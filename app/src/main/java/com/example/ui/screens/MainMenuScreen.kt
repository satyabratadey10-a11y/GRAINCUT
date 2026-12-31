package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.AspectRatioPreset
import com.example.model.KeyframeEngine
import com.example.model.McpServerState
import com.example.model.VideoProject
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MainMenuScreen(
    projects: List<VideoProject>,
    mcpState: McpServerState,
    onOpenProject: (VideoProject) -> Unit,
    onCreateProject: (String, AspectRatioPreset, Int) -> Unit,
    onDuplicateProject: (VideoProject) -> Unit,
    onDeleteProject: (String) -> Unit,
    onToggleMcp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var showCreateDialog by remember { mutableStateOf(false) }

    TexturedMonochromeBackdrop(modifier = modifier) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing,
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showCreateDialog = true
                    },
                    containerColor = AlabasterInk,
                    contentColor = ObsidianCharcoal,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("fab_new_project")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.action_new_project))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_new_project),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                ) {
                    // Minimal Textured Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(R.drawable.ic_graincut_mark_1798636304632),
                                contentDescription = "GrainCut logo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(1.dp, HairlineInk, RoundedCornerShape(8.dp))
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "GRAINCUT",
                                    style = MaterialTheme.typography.titleLarge.copy(letterSpacing = 1.6.sp),
                                    color = AlabasterInk
                                )
                                Text(
                                    text = "${projects.size} PROJECTS",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PewterMuted
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleMcp()
                            },
                            color = if (mcpState.running) AlabasterInk else DarkroomSurface,
                            contentColor = if (mcpState.running) ObsidianCharcoal else StoneGray,
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, if (mcpState.running) AlabasterInk else HairlineInk),
                            modifier = Modifier.testTag("hero_mcp_toggle")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (mcpState.running) ObsidianCharcoal else PewterMuted)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (mcpState.running) "MCP :${mcpState.port}" else "MCP OFF",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = HairlineInk.copy(alpha = 0.45f))

                    if (projects.isEmpty()) {
                        // Clean completely empty state on fresh install (0 projects)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 32.dp)
                                .testTag("empty_main_menu_state"),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(58.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(DarkroomSurface)
                                        .border(1.dp, HairlineInk, RoundedCornerShape(16.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.MovieFilter,
                                        contentDescription = null,
                                        tint = StoneGray,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.empty_projects_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = AlabasterInk,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = if (mcpState.running) {
                                        "MCP ready at ${mcpState.host}:${mcpState.port}/mcp.\nCreate a project or let your AI agent call create_project."
                                    } else {
                                        "Start a blank 60fps composition with the + button below."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = StoneGray,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 12.dp, bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(projects, key = { it.id }) { project ->
                                AnimatedVisibility(
                                    visible = true,
                                    enter = fadeIn() + slideInVertically { it / 6 }
                                ) {
                                    ProjectCard(
                                        project = project,
                                        onOpen = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onOpenProject(project)
                                        },
                                        onDuplicate = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onDuplicateProject(project)
                                        },
                                        onDelete = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onDeleteProject(project.id)
                                        },
                                        modifier = Modifier.padding(horizontal = 20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        NewProjectDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { title, ratio, fps ->
                showCreateDialog = false
                onCreateProject(title, ratio, fps)
            }
        )
    }
}

@Composable
private fun StudioMetricPill(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = SilverChalk,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(ObsidianCharcoal.copy(alpha = 0.72f))
            .border(1.dp, HairlineInk.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun ProjectCard(
    project: VideoProject,
    onOpen: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val previewRes = remember(project.thumbnailResName) {
        when (project.thumbnailResName) {
            "img_clip_noir" -> R.drawable.img_clip_noir
            "img_studio_hero" -> R.drawable.img_studio_hero
            else -> context.resources.getIdentifier(project.thumbnailResName, "drawable", context.packageName)
                .takeIf { it != 0 } ?: R.drawable.img_clip_kinetic
        }
    }
    val previewPainter = if (LocalInspectionMode.current) painterResource(previewRes) else null
    val keyframeTotal = remember(project.layers) { project.layers.sumOf { it.keyframes.size } }
    val dateLabel = remember(project.updatedAtMs) {
        SimpleDateFormat("MMM d · HH:mm", Locale.getDefault()).format(Date(project.updatedAtMs))
    }

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        color = DarkroomSurface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.85f)),
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("project_card_${project.id}")
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(142.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            ) {
                AsyncImage(
                    model = previewRes,
                    contentDescription = "Thumbnail for ${project.title}",
                    placeholder = previewPainter,
                    error = previewPainter,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xCC121213))
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StudioMetricPill(project.aspectRatio.label)
                    StudioMetricPill("${project.fps} FPS")
                }
                Text(
                    text = KeyframeEngine.formatTimecode(project.durationMs, project.fps),
                    style = MaterialTheme.typography.labelMedium,
                    color = AlabasterInk,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(ObsidianCharcoal.copy(alpha = 0.82f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = project.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = AlabasterInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "${project.layers.size} layers · $keyframeTotal keyframes · ${project.nodes.size} nodes · $dateLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoneGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDuplicate,
                    modifier = Modifier.testTag("duplicate_${project.id}")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate project", tint = SilverChalk, modifier = Modifier.size(19.dp))
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_${project.id}")
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete project", tint = StoneGray, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun NewProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (String, AspectRatioPreset, Int) -> Unit
) {
    var title by remember { mutableStateOf("Untitled Cut") }
    var aspect by remember { mutableStateOf(AspectRatioPreset.LANDSCAPE_16_9) }
    var fps by remember { mutableIntStateOf(60) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MatteGraphite,
        titleContentColor = AlabasterInk,
        textContentColor = SilverChalk,
        shape = RoundedCornerShape(22.dp),
        title = { Text("New Composition", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Project title") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_project_title_input")
                )
                Text("ASPECT RATIO", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AspectRatioPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = aspect == preset,
                            onClick = { aspect = preset },
                            label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text("FRAME RATE", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(24, 30, 60).forEach { rate ->
                        FilterChip(
                            selected = fps == rate,
                            onClick = { fps = rate },
                            label = { Text("${rate}fps", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text(
                    "Timeline expands automatically for any video or short length.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PewterMuted
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title, aspect, fps) },
                colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                modifier = Modifier.testTag("confirm_create_project_button")
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StoneGray)
            }
        }
    )
}
