package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*

/**
 * 25 AE & Sapphire-Style Effects Browser and Live Stack Inspector:
 * - Apply to Master composition OR individually to any selected layer
 * - Filter by category (All, S_*, Glow, Shake/Motion, Distort, Film/Retro) or search
 * - Live toggle, delete, and 3 contextual sliders per applied effect
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EffectsPanel(
    project: VideoProject,
    selectedLayerId: String?,
    onAddEffect: (targetLayerId: String?, type: EffectType) -> Unit,
    onUpdateEffect: (targetLayerId: String?, effectId: String, (AppliedEffect) -> AppliedEffect) -> Unit,
    onRemoveEffect: (targetLayerId: String?, effectId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val selectedLayer = remember(project.layers, selectedLayerId) {
        project.layers.find { it.id == selectedLayerId }
    }
    var targetLayerMode by remember(selectedLayerId) { mutableStateOf(selectedLayerId != null) }
    val activeTargetId = if (targetLayerMode && selectedLayer != null) selectedLayer.id else null
    val activeEffects = if (activeTargetId != null) {
        selectedLayer?.effects ?: emptyList()
    } else {
        project.effects
    }

    var selectedCategory by remember { mutableStateOf(EffectCategory.ALL) }
    var searchQuery by remember { mutableStateOf("") }

    val filteredCatalog = remember(selectedCategory, searchQuery) {
        EffectType.entries.filter { fx ->
            val catMatch = selectedCategory == EffectCategory.ALL || fx.category == selectedCategory
            val q = searchQuery.trim()
            val textMatch = q.isEmpty() || fx.label.contains(q, true) || fx.name.contains(q, true) || fx.category.label.contains(q, true)
            catMatch && textMatch
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f))
    ) {
        // 1. Target Switcher (Selected Layer vs Master Composition)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DarkroomSurface)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = { targetLayerMode = false },
                shape = RoundedCornerShape(10.dp),
                color = if (activeTargetId == null) AlabasterInk else ElevatedAsh,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("fx_target_master")
            ) {
                Text(
                    "Master (${project.effects.size})",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (activeTargetId == null) ObsidianCharcoal else SilverChalk,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
            if (selectedLayer != null) {
                Surface(
                    onClick = { targetLayerMode = true },
                    shape = RoundedCornerShape(10.dp),
                    color = if (activeTargetId != null) AlabasterInk else ElevatedAsh,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .minimumInteractiveComponentSize()
                        .testTag("fx_target_layer")
                ) {
                    Text(
                        "${selectedLayer.name} (${selectedLayer.effects.size})",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (activeTargetId != null) ObsidianCharcoal else SilverChalk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${EffectType.entries.size} FX",
                style = MaterialTheme.typography.labelSmall,
                color = PewterMuted
            )
        }

        // 2. Scrollable Stack + Search + 25-Effect Catalog
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Applied Effects Stack
            if (activeEffects.isNotEmpty()) {
                item {
                    Text(
                        "ACTIVE STACK · ${if (activeTargetId != null) selectedLayer?.name?.uppercase() else "MASTER"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StoneGray
                    )
                }
                items(activeEffects, key = { it.id }) { fx ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = DarkroomSurface,
                        border = BorderStroke(1.dp, if (fx.enabled) AlabasterInk.copy(alpha = 0.55f) else HairlineInk.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    fx.type.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (fx.enabled) AlabasterInk else PewterMuted,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    fx.type.category.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = StoneGray,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(ElevatedAsh)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                                IconButton(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateEffect(activeTargetId, fx.id) { it.copy(enabled = !it.enabled) }
                                    }
                                ) {
                                    Icon(
                                        if (fx.enabled) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                        contentDescription = "Toggle effect",
                                        tint = if (fx.enabled) AlabasterInk else PewterMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onRemoveEffect(activeTargetId, fx.id)
                                    }
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Remove effect",
                                        tint = StoneGray,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            if (fx.enabled) {
                                FxSlider(fx.type.intensityLabel, fx.intensity) { v ->
                                    onUpdateEffect(activeTargetId, fx.id) { it.copy(intensity = v) }
                                }
                                FxSlider(fx.type.paramALabel, fx.paramA) { v ->
                                    onUpdateEffect(activeTargetId, fx.id) { it.copy(paramA = v) }
                                }
                                FxSlider(fx.type.paramBLabel, fx.paramB) { v ->
                                    onUpdateEffect(activeTargetId, fx.id) { it.copy(paramB = v) }
                                }
                            }
                        }
                    }
                }
            }

            // Search & Category Filter Chips
            item {
                Spacer(Modifier.height(2.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search 25 effects (S_Shake, Glow, Glitch...)", style = MaterialTheme.typography.bodySmall, color = PewterMuted) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = StoneGray, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = StoneGray, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fx_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(EffectCategory.entries) { cat ->
                        val sel = selectedCategory == cat
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedCategory = cat
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) AlabasterInk else ElevatedAsh,
                            border = BorderStroke(1.dp, if (sel) AlabasterInk else HairlineInk),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text(
                                cat.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (sel) ObsidianCharcoal else SilverChalk,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            // 2-Column Effect Cards Grid
            items(filteredCatalog.chunked(2)) { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { fxType ->
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onAddEffect(activeTargetId, fxType)
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = DarkroomSurface,
                            border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.75f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag("add_fx_${fxType.name.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 11.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        fxType.label,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = AlabasterInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        fxType.category.label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                        color = PewterMuted,
                                        maxLines = 1
                                    )
                                }
                                Icon(
                                    Icons.Rounded.Add,
                                    contentDescription = "Add ${fxType.label}",
                                    tint = SilverChalk,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    if (rowItems.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FxSlider(
    label: String,
    value: Float,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = SilverChalk)
            Text("${(value * 100).toInt()}%", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = AlabasterInk)
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onChange,
            valueRange = 0f..1f,
            thumb = {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(AlabasterInk)
                        .border(1.5.dp, ObsidianCharcoal, CircleShape)
                )
            },
            track = { state ->
                val frac = state.value.coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(HairlineInk)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .fillMaxHeight()
                            .background(AlabasterInk)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
