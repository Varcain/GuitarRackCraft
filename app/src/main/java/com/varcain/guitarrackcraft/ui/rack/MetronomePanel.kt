// SPDX-License-Identifier: GPL-3.0-or-later
package com.varcain.guitarrackcraft.ui.rack

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun MetronomePanel(state: MetronomeState, engineRunning: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val playIcon = if (state.playing) Icons.Default.Stop else Icons.Default.PlayArrow
    val action = if (state.playing) "Stop" else "Start"
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 5.dp
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f)
                        .clickable(onClickLabel = if (expanded) "Collapse" else "Expand") {
                            expanded = !expanded
                        }
                        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetronomeIcon(state.beat == 0)
                    Text(
                        "Metronome",
                        modifier = if (expanded) Modifier.weight(1f) else Modifier,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (!expanded) {
                        Text("${state.bpm} BPM", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.weight(1f))
                    }
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = if (expanded) Modifier.padding(end = 12.dp) else Modifier
                    )
                }
                if (expanded) {
                    Spacer(Modifier.width(8.dp))
                    MeterMenu(state)
                } else {
                    FilledIconButton(onClick = state::togglePlay, enabled = engineRunning) {
                        Icon(playIcon, contentDescription = "$action metronome")
                    }
                }
            }
            if (state.waiting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Waiting for Play or Record",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = state::startNow, enabled = engineRunning) {
                        Text("Start now")
                    }
                }
            }
            if (expanded) {
                TempoControls(state)
                BeatAccents(state)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.VolumeUp, null, Modifier.size(18.dp))
                    Text("Click volume", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = state.volume.toFloat(),
                        onValueChange = { state.changeVolume(it.roundToInt()) },
                        valueRange = 0f..100f,
                        modifier = Modifier.weight(1f).semantics {
                            contentDescription = "Click volume"
                            stateDescription = "${state.volume}%"
                        }
                    )
                    Text("${state.volume}%", style = MaterialTheme.typography.labelMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = state::tap, modifier = Modifier.weight(1f)) {
                        Text("Tap tempo")
                    }
                    Button(onClick = state::togglePlay, enabled = engineRunning, modifier = Modifier.weight(1f)) {
                        Icon(playIcon, null)
                        Spacer(Modifier.width(6.dp))
                        Text(action)
                    }
                }
                if (!state.playing) {
                    TextButton(
                        onClick = state::waitForTransport,
                        enabled = engineRunning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Start with Play or Record")
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun MetronomeIcon(downbeat: Boolean) {
    val color = if (downbeat) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        fun line(x: Int, y: Int, endX: Int, endY: Int) {
            drawLine(color, Offset(x * unit, y * unit), Offset(endX * unit, endY * unit),
                strokeWidth = unit * 2, cap = StrokeCap.Round)
        }
        line(14, 4, 9, 4)
        line(9, 4, 3, 21)
        line(3, 21, 21, 21)
        line(21, 21, 18, 12)
        line(5, 16, 19, 16)
        line(11, 16, 21, 3)
        line(15, 6, 19, 9)
    }
}

@Composable
private fun MeterMenu(state: MetronomeState) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.semantics { contentDescription = "Time signature" }
        ) {
            Text("${state.beats}/4")
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (beats in 2..6) {
                DropdownMenuItem(
                    text = { Text("$beats/4") },
                    onClick = {
                        state.changeMeter(beats)
                        open = false
                    }
                )
            }
        }
    }
}

@Composable
private fun TempoControls(state: MetronomeState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        FilledTonalIconButton(
            enabled = state.bpm > 30,
            onClick = { state.changeTempo(state.bpm - 1) }
        ) { Icon(Icons.Default.Remove, "Decrease tempo") }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(state.bpm.toString(), style = MaterialTheme.typography.displayMedium)
            Text("BPM", color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 4.dp, bottom = 7.dp))
        }
        FilledTonalIconButton(
            enabled = state.bpm < 240,
            onClick = { state.changeTempo(state.bpm + 1) }
        ) { Icon(Icons.Default.Add, "Increase tempo") }
    }
    Slider(
        value = state.bpm.toFloat(),
        onValueChange = { state.changeTempo(it.roundToInt()) },
        valueRange = 30f..240f,
        modifier = Modifier.semantics {
            contentDescription = "Tempo"
            stateDescription = "${state.bpm} BPM"
        }
    )
}

@Composable
private fun BeatAccents(state: MetronomeState) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(state.beats) { index ->
            val accented = (state.accents and (1 shl index)) != 0
            val current = state.beat == index
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                color = when {
                    current -> colors.secondary
                    accented -> colors.primaryContainer
                    else -> colors.surfaceVariant
                },
                contentColor = when {
                    current -> colors.onSecondary
                    accented -> colors.onPrimaryContainer
                    else -> colors.onSurfaceVariant
                }
            ) {
                Box(
                    Modifier.height(48.dp)
                        .toggleable(value = accented, role = Role.Checkbox) { state.toggleAccent(index) }
                        .semantics { contentDescription = "Accent beat ${index + 1}" },
                    contentAlignment = Alignment.Center
                ) {
                    Text((index + 1).toString(), fontWeight = FontWeight.Bold)
                    if (accented) {
                        Divider(Modifier.align(Alignment.BottomCenter).padding(bottom = 7.dp).width(14.dp),
                            thickness = 3.dp, color = LocalContentColor.current)
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
        Text("Tap a beat to toggle its accent", color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
}
