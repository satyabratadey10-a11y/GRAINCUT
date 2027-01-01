package com.example.ui.editor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.model.*
import com.example.ui.theme.*

/**
 * Auto-Caption Studio Panel:
 * - Connects directly to local/LAN whisper.cpp server (`whisper-server /inference`) using real 16kHz WAV audio extraction
 * - Also supports importing .SRT/.VTT subtitle files, RMS voice-activity-aligned text splitting, and on-device Live Mic dictation
 * - Spawns real, independent LayerType.TEXT layers so every caption's scale, position, animation keyframes, FX, and speed curve
 *   are 100% customizable manually and via local MCP AI Agents.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptionsPanel(
    project: VideoProject,
    selectedLayerId: String?,
    captionSettings: CaptionSettings,
    isGenerating: Boolean,
    statusMessage: String?,
    onUpdateSettings: ((CaptionSettings) -> CaptionSettings) -> Unit,
    onGenerateWhisper: () -> Unit,
    onImportSrtText: (String) -> Unit,
    onAlignTranscript: (String) -> Unit,
    onAddDictatedCaption: (String) -> Unit,
    onStyleAllCaptions: () -> Unit,
    onClearCaptions: () -> Unit,
    onSelectCaptionLayer: (EditorLayer) -> Unit,
    onEditCaptionText: (String, String) -> Unit,
    onDeleteCaptionLayer: (String) -> Unit,
    onJumpToFx: (String) -> Unit,
    onJumpToTimeline: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var sourceMode by remember { mutableStateOf(CaptionSourceMode.WHISPER) }
    var transcriptDraft by remember { mutableStateOf("") }
    var srtDraft by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var micStatus by remember { mutableStateOf<String?>(null) }

    val selectedLayer = remember(project.layers, selectedLayerId) {
        project.layers.find { it.id == selectedLayerId }
    }
    val hasMediaForAudio = selectedLayer?.let {
        (it.type == LayerType.VIDEO || it.type == LayerType.AUDIO) && !it.mediaUri.isNullOrBlank()
    } == true

    val captionLayers = remember(project.layers) {
        project.layers
            .filter { it.type == LayerType.TEXT && it.name.startsWith("CC:", ignoreCase = true) }
            .sortedBy { it.startMs }
    }

    val srtPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()?.let { content ->
                if (content.isNotBlank()) onImportSrtText(content)
            }
        }
    }

    val speechRecognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    DisposableEffect(speechRecognizer) {
        onDispose { speechRecognizer?.destroy() }
    }

    fun startDictation() {
        val sr = speechRecognizer ?: run {
            micStatus = "Speech recognition unavailable on this device"
            return
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { isListening = true; micStatus = "Listening..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false }
            override fun onError(error: Int) { isListening = false; micStatus = "Mic stopped (code $error)" }
            override fun onResults(results: Bundle?) {
                isListening = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (!text.isNullOrEmpty()) {
                    onAddDictatedCaption(text)
                    micStatus = "Added caption: $text"
                } else {
                    micStatus = "No speech detected"
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        sr.startListening(intent)
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startDictation() else micStatus = "Microphone permission required for Live Mic"
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f)),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Target Layer Banner
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, if (hasMediaForAudio) AlabasterInk.copy(alpha = 0.55f) else HairlineInk),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        if (hasMediaForAudio) Icons.Rounded.GraphicEq else Icons.Rounded.ClosedCaption,
                        contentDescription = null,
                        tint = if (hasMediaForAudio) AlabasterInk else StoneGray,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                hasMediaForAudio && selectedLayer != null -> "Target: ${selectedLayer.name} (${KeyframeEngine.formatTimecode(selectedLayer.durationMs, project.fps)})"
                                selectedLayer != null -> "Selected: ${selectedLayer.name} (no audio track)"
                                else -> "Select a Video or Audio layer first"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = AlabasterInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Each caption spawns as a real editable Text layer",
                            style = MaterialTheme.typography.labelSmall,
                            color = StoneGray
                        )
                    }
                    Text(
                        "${captionLayers.size} CC",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = SilverChalk
                    )
                }
            }
        }

        // 2. Source Mode Switcher (whisper.cpp / SRT / Align Text / Live Mic)
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CaptionSourceMode.entries) { mode ->
                    val sel = sourceMode == mode
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            sourceMode = mode
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (sel) AlabasterInk else DarkroomSurface,
                        border = BorderStroke(1.dp, if (sel) AlabasterInk else HairlineInk),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("caption_mode_${mode.name.lowercase()}")
                    ) {
                        Text(
                            mode.label,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (sel) ObsidianCharcoal else SilverChalk,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }

        // 3. Active Engine Controls
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (sourceMode) {
                        CaptionSourceMode.WHISPER -> {
                            Text(
                                "whisper.cpp Server Endpoint",
                                style = MaterialTheme.typography.labelMedium,
                                color = AlabasterInk
                            )
                            OutlinedTextField(
                                value = captionSettings.whisperServerUrl,
                                onValueChange = { url -> onUpdateSettings { it.copy(whisperServerUrl = url) } },
                                label = { Text("Local/LAN /inference URL") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("whisper_url_input"),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AlabasterInk,
                                    unfocusedBorderColor = HairlineInk,
                                    focusedTextColor = AlabasterInk,
                                    unfocusedTextColor = SilverChalk
                                )
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = captionSettings.language,
                                    onValueChange = { lang -> onUpdateSettings { it.copy(language = lang) } },
                                    label = { Text("Lang") },
                                    singleLine = true,
                                    modifier = Modifier.width(104.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = AlabasterInk,
                                        unfocusedBorderColor = HairlineInk,
                                        focusedTextColor = AlabasterInk,
                                        unfocusedTextColor = SilverChalk
                                    )
                                )
                                Button(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onGenerateWhisper()
                                    },
                                    enabled = hasMediaForAudio && !isGenerating,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AlabasterInk,
                                        contentColor = ObsidianCharcoal
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("generate_whisper_button")
                                ) {
                                    if (isGenerating) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = ObsidianCharcoal
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Transcribing...")
                                    } else {
                                        Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Auto Captions", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Text(
                                "Extracts 16kHz PCM WAV on-device and posts to your running whisper.cpp server (`whisper-server --port 8080`).",
                                style = MaterialTheme.typography.labelSmall,
                                color = StoneGray
                            )
                        }

                        CaptionSourceMode.SRT -> {
                            Button(
                                onClick = {
                                    srtPickerLauncher.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream"))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("import_srt_file_button")
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick .SRT / .VTT File", fontWeight = FontWeight.Bold)
                            }
                            OutlinedTextField(
                                value = srtDraft,
                                onValueChange = { srtDraft = it },
                                label = { Text("Or paste SRT / VTT subtitle text") },
                                minLines = 3,
                                maxLines = 5,
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AlabasterInk,
                                    unfocusedBorderColor = HairlineInk,
                                    focusedTextColor = AlabasterInk,
                                    unfocusedTextColor = SilverChalk
                                )
                            )
                            OutlinedButton(
                                onClick = {
                                    if (srtDraft.isNotBlank()) {
                                        onImportSrtText(srtDraft)
                                        srtDraft = ""
                                    }
                                },
                                enabled = srtDraft.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text("Parse & Build Text Layers", color = AlabasterInk)
                            }
                        }

                        CaptionSourceMode.ALIGN -> {
                            OutlinedTextField(
                                value = transcriptDraft,
                                onValueChange = { transcriptDraft = it },
                                label = { Text("Paste script / spoken text") },
                                minLines = 3,
                                maxLines = 5,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("caption_align_input"),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AlabasterInk,
                                    unfocusedBorderColor = HairlineInk,
                                    focusedTextColor = AlabasterInk,
                                    unfocusedTextColor = SilverChalk
                                )
                            )
                            Button(
                                onClick = {
                                    if (transcriptDraft.isNotBlank()) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onAlignTranscript(transcriptDraft)
                                        transcriptDraft = ""
                                    }
                                },
                                enabled = transcriptDraft.isNotBlank() && !isGenerating,
                                colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("align_transcript_button")
                            ) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (hasMediaForAudio) "Sync to Audio Speech & Create" else "Split Across Layer Timing",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        CaptionSourceMode.MIC -> {
                            Button(
                                onClick = {
                                    if (isListening) {
                                        speechRecognizer?.stopListening()
                                        isListening = false
                                    } else {
                                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                        if (granted) startDictation() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isListening) ElevatedAsh else AlabasterInk,
                                    contentColor = if (isListening) AlabasterInk else ObsidianCharcoal
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("caption_mic_button")
                            ) {
                                Icon(if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (isListening) "Stop Listening" else "Dictate Caption at Playhead", fontWeight = FontWeight.Bold)
                            }
                            micStatus?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = SilverChalk)
                            }
                        }
                    }

                    if (!statusMessage.isNullOrBlank()) {
                        Text(statusMessage, style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                    }
                }
            }
        }

        // 4. Caption Style, Animation & Placement Controls
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("STYLE & ANIMATION PRESET", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        if (captionLayers.isNotEmpty()) {
                            TextButton(
                                onClick = onStyleAllCaptions,
                                modifier = Modifier.heightIn(min = 36.dp)
                            ) {
                                Text("Apply to All", style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                            }
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(CaptionAnimPreset.entries) { preset ->
                            val sel = captionSettings.animPreset == preset
                            FilterChip(
                                selected = sel,
                                onClick = { onUpdateSettings { it.copy(animPreset = preset) } },
                                label = { Text(preset.label) },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Words / Line: ${captionSettings.wordsPerCaption}", style = MaterialTheme.typography.labelSmall, color = SilverChalk)
                            Slider(
                                value = captionSettings.wordsPerCaption.toFloat(),
                                onValueChange = { v -> onUpdateSettings { it.copy(wordsPerCaption = v.toInt().coerceIn(1, 10)) } },
                                valueRange = 1f..10f
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Scale: ${"%.2f".format(captionSettings.scale)}x", style = MaterialTheme.typography.labelSmall, color = SilverChalk)
                            Slider(
                                value = captionSettings.scale,
                                onValueChange = { v -> onUpdateSettings { it.copy(scale = v) } },
                                valueRange = 0.5f..2.0f
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Vertical Position: ${"%.2f".format(captionSettings.positionY)}", style = MaterialTheme.typography.labelSmall, color = SilverChalk)
                            Slider(
                                value = captionSettings.positionY,
                                onValueChange = { v -> onUpdateSettings { it.copy(positionY = v) } },
                                valueRange = -0.8f..0.85f
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        FilterChip(
                            selected = captionSettings.uppercase,
                            onClick = { onUpdateSettings { it.copy(uppercase = !it.uppercase) } },
                            label = { Text("CAPS") },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                }
            }
        }

        // 5. Generated Caption Layers List (Tap any to customize position, scale, keyframes, FX!)
        if (captionLayers.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CAPTION LAYERS (${captionLayers.size})", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    TextButton(onClick = onClearCaptions) {
                        Text("Clear All", style = MaterialTheme.typography.labelSmall, color = DangerCharcoal)
                    }
                }
            }
            items(captionLayers, key = { it.id }) { layer ->
                val isSel = layer.id == selectedLayerId
                Surface(
                    onClick = { onSelectCaptionLayer(layer) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSel) ElevatedAsh else DarkroomSurface,
                    border = BorderStroke(1.dp, if (isSel) AlabasterInk else HairlineInk),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "${KeyframeEngine.formatTimecode(layer.startMs, project.fps)} → ${KeyframeEngine.formatTimecode(layer.startMs + layer.durationMs, project.fps)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = SilverChalk
                            )
                            Row {
                                IconButton(onClick = { onJumpToTimeline(layer.id) }) {
                                    Icon(Icons.Rounded.ViewTimeline, contentDescription = "Edit keyframes on timeline", tint = SilverChalk, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onJumpToFx(layer.id) }) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = "Add FX to caption", tint = SilverChalk, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onDeleteCaptionLayer(layer.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete caption", tint = DangerCharcoal, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        OutlinedTextField(
                            value = layer.textContent,
                            onValueChange = { txt -> onEditCaptionText(layer.id, txt) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = AlabasterInk,
                                unfocusedBorderColor = HairlineInk,
                                focusedTextColor = AlabasterInk,
                                unfocusedTextColor = AlabasterInk
                            )
                        )
                    }
                }
            }
        }
    }
}
